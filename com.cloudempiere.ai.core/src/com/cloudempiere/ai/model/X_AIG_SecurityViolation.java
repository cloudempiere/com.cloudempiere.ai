/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 1999-2012 ComPiere, Inc. All Rights Reserved.                *
 * This program is free software, you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY, without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program, if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 * For the text or an alternative of this public license, you may reach us    *
 * ComPiere, Inc., 2620 Augustine Dr. #245, Santa Clara, CA 95054, USA        *
 * or via info@compiere.org or http://www.compiere.org/license.html           *
 *****************************************************************************/
/** Generated Model - DO NOT CHANGE */
package com.cloudempiere.ai.model;

import java.sql.ResultSet;
import java.util.Properties;

import org.compiere.model.I_Persistent;
import org.compiere.model.PO;
import org.compiere.model.POInfo;

/** Generated Model for AIG_SecurityViolation (CLD-2546)
 *  @author iDempiere (generated)
 *  @version Release 14 - $Id$ */
@org.adempiere.base.Model(table="AIG_SecurityViolation")
public class X_AIG_SecurityViolation extends PO implements I_AIG_SecurityViolation, I_Persistent
{

	private static final long serialVersionUID = 20261212L;

    /** Standard Constructor */
    public X_AIG_SecurityViolation (Properties ctx, int AIG_SecurityViolation_ID, String trxName)
    {
      super (ctx, AIG_SecurityViolation_ID, trxName);
    }

    /** Standard Constructor */
    public X_AIG_SecurityViolation (Properties ctx, int AIG_SecurityViolation_ID, String trxName, String ... virtualColumns)
    {
      super (ctx, AIG_SecurityViolation_ID, trxName, virtualColumns);
    }

    /** Load Constructor */
    public X_AIG_SecurityViolation (Properties ctx, ResultSet rs, String trxName)
    {
      super (ctx, rs, trxName);
    }

    /** AccessLevel
      * @return 6 - System - Client
      */
    protected int get_AccessLevel()
    {
      return accessLevel.intValue();
    }

    /** Load Meta Data */
    protected POInfo initPO (Properties ctx)
    {
      POInfo poi = POInfo.getPOInfo (ctx, Table_ID, get_TrxName());
      return poi;
    }

    public String toString()
    {
      StringBuilder sb = new StringBuilder ("X_AIG_SecurityViolation[")
        .append(get_ID()).append("]");
      return sb.toString();
    }

	/** AIGViolationSource AD_Reference_ID=800205 */
	public static final int AIGVIOLATIONSOURCE_AD_Reference_ID=800205;
	/** Input guardrail = I */
	public static final String AIGVIOLATIONSOURCE_InputGuardrail = "I";
	/** Output guardrail = O */
	public static final String AIGVIOLATIONSOURCE_OutputGuardrail = "O";
	/** Query access = Q */
	public static final String AIGVIOLATIONSOURCE_QueryAccess = "Q";

	/** Set Role.
		@param AD_Role_ID Role
	*/
	public void setAD_Role_ID (int AD_Role_ID)
	{
		if (AD_Role_ID < 1)
			set_ValueNoCheck (COLUMNNAME_AD_Role_ID, null);
		else
			set_ValueNoCheck (COLUMNNAME_AD_Role_ID, Integer.valueOf(AD_Role_ID));
	}

	/** Get Role.
		@return Role
	*/
	public int getAD_Role_ID()
	{
		Integer ii = (Integer)get_Value(COLUMNNAME_AD_Role_ID);
		if (ii == null)
			 return 0;
		return ii.intValue();
	}

	/** Set User/Contact.
		@param AD_User_ID User/Contact
	*/
	public void setAD_User_ID (int AD_User_ID)
	{
		if (AD_User_ID < 1)
			set_ValueNoCheck (COLUMNNAME_AD_User_ID, null);
		else
			set_ValueNoCheck (COLUMNNAME_AD_User_ID, Integer.valueOf(AD_User_ID));
	}

	/** Get User/Contact.
		@return User/Contact
	*/
	public int getAD_User_ID()
	{
		Integer ii = (Integer)get_Value(COLUMNNAME_AD_User_ID);
		if (ii == null)
			 return 0;
		return ii.intValue();
	}

	/** Set AI Provider.
		@param AIG_Provider_ID AI Provider
	*/
	public void setAIG_Provider_ID (int AIG_Provider_ID)
	{
		if (AIG_Provider_ID < 1)
			set_ValueNoCheck (COLUMNNAME_AIG_Provider_ID, null);
		else
			set_ValueNoCheck (COLUMNNAME_AIG_Provider_ID, Integer.valueOf(AIG_Provider_ID));
	}

	/** Get AI Provider.
		@return AI Provider
	*/
	public int getAIG_Provider_ID()
	{
		Integer ii = (Integer)get_Value(COLUMNNAME_AIG_Provider_ID);
		if (ii == null)
			 return 0;
		return ii.intValue();
	}

	/** Set AI Query Audit.
		@param AIG_QueryAudit_ID AI Query Audit
	*/
	public void setAIG_QueryAudit_ID (int AIG_QueryAudit_ID)
	{
		if (AIG_QueryAudit_ID < 1)
			set_ValueNoCheck (COLUMNNAME_AIG_QueryAudit_ID, null);
		else
			set_ValueNoCheck (COLUMNNAME_AIG_QueryAudit_ID, Integer.valueOf(AIG_QueryAudit_ID));
	}

	/** Get AI Query Audit.
		@return AI Query Audit
	*/
	public int getAIG_QueryAudit_ID()
	{
		Integer ii = (Integer)get_Value(COLUMNNAME_AIG_QueryAudit_ID);
		if (ii == null)
			 return 0;
		return ii.intValue();
	}

	/** Set AI Security Violation.
		@param AIG_SecurityViolation_ID AI Security Violation
	*/
	public void setAIG_SecurityViolation_ID (int AIG_SecurityViolation_ID)
	{
		if (AIG_SecurityViolation_ID < 1)
			set_ValueNoCheck (COLUMNNAME_AIG_SecurityViolation_ID, null);
		else
			set_ValueNoCheck (COLUMNNAME_AIG_SecurityViolation_ID, Integer.valueOf(AIG_SecurityViolation_ID));
	}

	/** Get AI Security Violation.
		@return AI Security Violation
	*/
	public int getAIG_SecurityViolation_ID()
	{
		Integer ii = (Integer)get_Value(COLUMNNAME_AIG_SecurityViolation_ID);
		if (ii == null)
			 return 0;
		return ii.intValue();
	}

	/** Set AIG_SecurityViolation_UU.
		@param AIG_SecurityViolation_UU AIG_SecurityViolation_UU
	*/
	public void setAIG_SecurityViolation_UU (String AIG_SecurityViolation_UU)
	{
		set_ValueNoCheck (COLUMNNAME_AIG_SecurityViolation_UU, AIG_SecurityViolation_UU);
	}

	/** Get AIG_SecurityViolation_UU.
		@return AIG_SecurityViolation_UU
	*/
	public String getAIG_SecurityViolation_UU()
	{
		return (String)get_Value(COLUMNNAME_AIG_SecurityViolation_UU);
	}

	/** Set Permission Denied Reason.
		@param AIGPermissionDeniedReason Permission Denied Reason
	*/
	public void setAIGPermissionDeniedReason (String AIGPermissionDeniedReason)
	{
		set_ValueNoCheck (COLUMNNAME_AIGPermissionDeniedReason, AIGPermissionDeniedReason);
	}

	/** Get Permission Denied Reason.
		@return Permission Denied Reason
	*/
	public String getAIGPermissionDeniedReason()
	{
		return (String)get_Value(COLUMNNAME_AIGPermissionDeniedReason);
	}

	/** Set Violation Source.
		@param AIGViolationSource Violation Source
	*/
	public void setAIGViolationSource (String AIGViolationSource)
	{
		set_ValueNoCheck (COLUMNNAME_AIGViolationSource, AIGViolationSource);
	}

	/** Get Violation Source.
		@return Violation Source
	*/
	public String getAIGViolationSource()
	{
		return (String)get_Value(COLUMNNAME_AIGViolationSource);
	}

	/** Set Violation Type.
		@param AIGViolationType Violation Type
	*/
	public void setAIGViolationType (String AIGViolationType)
	{
		set_ValueNoCheck (COLUMNNAME_AIGViolationType, AIGViolationType);
	}

	/** Get Violation Type.
		@return Violation Type
	*/
	public String getAIGViolationType()
	{
		return (String)get_Value(COLUMNNAME_AIGViolationType);
	}
}
